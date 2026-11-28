package com.usbrepair.diagnostics.ui.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.usbrepair.diagnostics.ui.LogLevel
import com.usbrepair.diagnostics.ui.OperationLogEntry
import com.usbrepair.diagnostics.ui.UsbRepairActions
import com.usbrepair.diagnostics.ui.UsbRepairUiState
import com.usbrepair.diagnostics.ui.theme.AppTheme
import com.usbrepair.diagnostics.ui.theme.MonoStyle
import com.usbrepair.diagnostics.ui.theme.Spacing
import com.usbrepair.diagnostics.usb.ScsiCommandType
import com.usbrepair.diagnostics.usb.ScsiLogEntry

/** Live activity log and the SCSI command console; the list takes all remaining height. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsTab(state: UsbRepairUiState, actions: UsbRepairActions) {
    var page by rememberSaveable { mutableIntStateOf(0) }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 900.dp).fillMaxSize().padding(horizontal = Spacing.md, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                    listOf("Activity (${state.activityLog.size})", "SCSI (${state.scsiLogs.size})").forEachIndexed { i, label ->
                        SegmentedButton(
                            selected = page == i,
                            onClick = { page = i },
                            shape = SegmentedButtonDefaults.itemShape(i, 2),
                        ) { Text(label, maxLines = 1) }
                    }
                }
                IconButton(
                    onClick = actions.onClearLog,
                    enabled = page == 0 && state.activityLog.isNotEmpty(),
                    modifier = Modifier.padding(start = Spacing.xs),
                ) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear activity log")
                }
            }

            if (page == 1) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    ScsiCommandType.entries.forEach { cmd ->
                        AssistChip(
                            onClick = { actions.onSendScsi(cmd) },
                            enabled = state.isConnected && !state.isRunning,
                            label = { Text("${cmd.label} ${cmd.opcodeHex}", style = MaterialTheme.typography.labelMedium) },
                        )
                    }
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth().weight(1f),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                if (page == 0) ActivityList(state.activityLog) else ScsiList(state.scsiLogs, state.isConnected)
            }
        }
    }
}

@Composable
private fun ActivityList(entries: List<OperationLogEntry>) {
    if (entries.isEmpty()) {
        EmptyLog("Events appear here as you connect, scan, repair or format.")
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = Spacing.sm)) {
        items(entries, key = { it.id }) { e ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp)) {
                Text(e.timestamp, style = MonoStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LevelTag(e.level, Modifier.padding(horizontal = Spacing.sm))
                Text(e.message, style = MonoStyle, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun LevelTag(level: LogLevel, modifier: Modifier = Modifier) {
    val s = AppTheme.status
    val (text, color) = when (level) {
        LogLevel.INFO -> "INF" to MaterialTheme.colorScheme.primary
        LogLevel.SUCCESS -> "OK " to s.success
        LogLevel.WARNING -> "WRN" to s.warning
        LogLevel.ERROR -> "ERR" to s.danger
    }
    Text(text, style = MonoStyle, fontWeight = FontWeight.Bold, color = color, maxLines = 1, softWrap = false, modifier = modifier)
}

@Composable
private fun ScsiList(entries: List<ScsiLogEntry>, connected: Boolean) {
    if (entries.isEmpty()) {
        EmptyLog(
            if (connected) {
                "Send a command above. Each reply shows the CDB, CSW status, raw bytes and decoded fields."
            } else {
                "Connect a drive to send SCSI commands."
            },
        )
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(entries, key = { it.id }) { e ->
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(e.timestamp, style = MonoStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        e.command,
                        style = MonoStyle,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = Spacing.sm).weight(1f),
                    )
                    Text(
                        e.cswStatus,
                        style = MonoStyle,
                        fontWeight = FontWeight.Bold,
                        color = if (e.passed) AppTheme.status.success else AppTheme.status.danger,
                    )
                }
                LogField("CDB", e.cdbHex)
                LogField("RAW", e.rawHex)
                Text(e.parsed, style = MonoStyle, color = MaterialTheme.colorScheme.primary)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun LogField(label: String, value: String) {
    Row {
        Text(
            label,
            style = MonoStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(end = Spacing.sm),
        )
        Text(value, style = MonoStyle, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f), maxLines = 2)
    }
}

@Composable
private fun EmptyLog(text: String) {
    Box(Modifier.fillMaxSize().padding(Spacing.lg), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
