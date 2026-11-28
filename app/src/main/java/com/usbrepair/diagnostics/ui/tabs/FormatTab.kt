package com.usbrepair.diagnostics.ui.tabs

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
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
import com.usbrepair.diagnostics.ui.owns
import com.usbrepair.diagnostics.ui.plural
import com.usbrepair.diagnostics.ui.theme.AppTheme
import com.usbrepair.diagnostics.ui.theme.Spacing
import com.usbrepair.diagnostics.usb.RunningMode
import com.usbrepair.diagnostics.usb.SectorState
import com.usbrepair.diagnostics.usb.UsbDriveInfo

/** Rebuild the drive as a single MBR + FAT32 volume. */
@Composable
fun FormatTab(state: UsbRepairUiState, actions: UsbRepairActions, onNavigate: (AppTab) -> Unit) {
    val mine = state.owns(RunningMode.FORMAT)
    val drive = state.activeDrive
    val written = (state.progress.coerceIn(0f, 1f) * 100).toInt()

    FunctionLayout(
        title = "Format drive",
        controls = {
            LayoutChange(drive)
            Callout(
                text = "Erases every file and partition on the drive.",
                tone = Tone.DANGER,
                icon = Icons.Rounded.WarningAmber,
            )
        },
        panel = { modifier ->
            OperationPanel(
                modifier = modifier,
                title = when {
                    drive == null -> "No drive connected"
                    mine -> state.taskTitle
                    else -> "Ready to format"
                },
                progress = if (mine) state.progress else 0f,
                active = state.runningMode == RunningMode.FORMAT,
                barColor = MaterialTheme.colorScheme.error,
                stats = listOf(
                    positionStat(state, mine),
                    speedStat(state, mine),
                    PanelStat("Capacity", drive?.capacityLabel ?: "—"),
                ),
                cells = if (mine) List(100) { i -> if (i < written) SectorState.OK else SectorState.UNSCANNED } else BlankCells,
                legend = listOf(
                    AppTheme.status.success to "Written",
                    MaterialTheme.colorScheme.surfaceContainerHighest to "Pending",
                ),
                result = if (mine && !state.isRunning) state.lastResult else null,
            )
        },
        action = {
            TabActionArea(state, RunningMode.FORMAT, actions, onNavigate, stopLabel = "Stop format") {
                ActionButton(
                    text = "Format as FAT32",
                    icon = Icons.Rounded.CleaningServices,
                    onClick = actions.onRequestFormat,
                    style = ActionStyle.DESTRUCTIVE,
                )
            }
        },
    )
}

/** Current layout → layout after formatting, side by side. */
@Composable
private fun LayoutChange(drive: UsbDriveInfo?) {
    val now = drive?.let {
        val first = it.partitions.firstOrNull()?.typeLabel
        it.partitionScheme to (if (it.partitions.size == 1 && first != null) first else plural(it.partitions.size, "partition"))
    } ?: ("—" to "No drive")
    val after = "MBR + FAT32" to (drive?.let { "${it.capacityLabel} volume" } ?: "Single volume")

    Row(
        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LayoutBox("Now", now.first, now.second, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f).fillMaxHeight())
        Icon(
            Icons.AutoMirrored.Rounded.ArrowForward,
            contentDescription = "becomes",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Spacing.sm).size(20.dp),
        )
        LayoutBox("After format", after.first, after.second, MaterialTheme.colorScheme.primary, Modifier.weight(1f).fillMaxHeight())
    }
}

@Composable
private fun LayoutBox(label: String, title: String, subtitle: String, titleColor: Color, modifier: Modifier) {
    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(title, style = MaterialTheme.typography.titleSmall, color = titleColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
