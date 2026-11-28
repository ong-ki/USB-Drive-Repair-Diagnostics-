package com.usbrepair.diagnostics.ui.tabs

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Healing
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.usbrepair.diagnostics.ui.AppTab
import com.usbrepair.diagnostics.ui.BlankCells
import com.usbrepair.diagnostics.ui.UsbRepairActions
import com.usbrepair.diagnostics.ui.UsbRepairUiState
import com.usbrepair.diagnostics.ui.components.ActionButton
import com.usbrepair.diagnostics.ui.components.ActionStyle
import com.usbrepair.diagnostics.ui.components.Callout
import com.usbrepair.diagnostics.ui.components.FunctionLayout
import com.usbrepair.diagnostics.ui.components.OperationPanel
import com.usbrepair.diagnostics.ui.components.PanelStat
import com.usbrepair.diagnostics.ui.components.TabActionArea
import com.usbrepair.diagnostics.ui.components.Tone
import com.usbrepair.diagnostics.ui.components.positionStat
import com.usbrepair.diagnostics.ui.components.speedStat
import com.usbrepair.diagnostics.ui.components.surfaceLegend
import com.usbrepair.diagnostics.ui.hasSurfaceData
import com.usbrepair.diagnostics.ui.owns
import com.usbrepair.diagnostics.ui.plural
import com.usbrepair.diagnostics.ui.theme.AppTheme
import com.usbrepair.diagnostics.ui.theme.Spacing
import com.usbrepair.diagnostics.usb.RunningMode

/** Zero-fill the bad areas found by the last scan, then verify them. */
@Composable
fun RepairTab(state: UsbRepairUiState, actions: UsbRepairActions, onNavigate: (AppTab) -> Unit) {
    val mine = state.owns(RunningMode.REPAIR)
    val surface = state.hasSurfaceData
    val bad = if (surface) state.errorCount else 0

    FunctionLayout(
        title = "Bad-sector repair",
        controls = {
            Callout(
                text = "Zero-fills unreadable areas so the drive's controller remaps them to spare blocks. " +
                    "Data stored in those sectors is lost.",
                tone = Tone.WARNING,
                icon = Icons.Rounded.WarningAmber,
            )
        },
        panel = { modifier ->
            OperationPanel(
                modifier = modifier,
                title = when {
                    !state.isConnected -> "No drive connected"
                    mine -> state.taskTitle
                    !surface -> "No scan results yet"
                    bad > 0 -> "${plural(bad, "bad area")} found"
                    else -> "No bad sectors found"
                },
                progress = if (mine) state.progress else 0f,
                active = state.runningMode == RunningMode.REPAIR,
                barColor = AppTheme.status.warning,
                stats = listOf(
                    PanelStat(
                        label = "Bad areas",
                        value = if (surface) bad.toString() else "—",
                        emphasis = if (bad > 0) Tone.DANGER else null,
                    ),
                    positionStat(state, mine),
                    speedStat(state, mine),
                ),
                cells = if (surface) state.sectors else BlankCells,
                legend = surfaceLegend(),
                result = if (mine && !state.isRunning) state.lastResult else null,
                placeholder = if (state.isConnected && !surface && !mine) {
                    {
                        Icon(
                            Icons.Rounded.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(32.dp),
                        )
                        Text(
                            text = "Scan the drive first to locate unreadable areas.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = Spacing.sm),
                        )
                        FilledTonalButton(onClick = { onNavigate(AppTab.SCAN) }) { Text("Go to Scan") }
                    }
                } else {
                    null
                },
            )
        },
        action = {
            TabActionArea(state, RunningMode.REPAIR, actions, onNavigate, stopLabel = "Stop repair") {
                ActionButton(
                    text = if (bad > 0) "Repair ${plural(bad, "bad area")}" else "Nothing to repair",
                    icon = Icons.Rounded.Healing,
                    onClick = actions.onRequestRepair,
                    enabled = bad > 0,
                    style = ActionStyle.DESTRUCTIVE,
                )
            }
        },
    )
}
