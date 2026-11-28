package com.usbrepair.diagnostics.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Eject
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.usbrepair.diagnostics.ui.UsbRepairActions
import com.usbrepair.diagnostics.ui.UsbRepairUiState
import com.usbrepair.diagnostics.ui.theme.AppTheme
import com.usbrepair.diagnostics.ui.theme.MonoStyle
import com.usbrepair.diagnostics.ui.theme.Spacing
import com.usbrepair.diagnostics.usb.UsbDriveInfo
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DriveDetailsSheet(
    drive: UsbDriveInfo,
    state: UsbRepairUiState,
    actions: UsbRepairActions,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        DriveDetailsContent(drive, state, actions, onDismiss, Modifier.verticalScroll(rememberScrollState()))
    }
}

/** Everything about the drive that does not need to be on screen all the time. */
@Composable
fun DriveDetailsContent(
    drive: UsbDriveInfo,
    state: UsbRepairUiState,
    actions: UsbRepairActions,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = Spacing.lg)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(48.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Usb, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(drive.productName, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${drive.manufacturer.ifBlank { "Unknown vendor" }} · ${drive.capacityLabel}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        DetailGroup("Identity") {
            KeyValueRow("VID : PID", "${drive.vendorIdHex} : ${drive.productIdHex}")
            KeyValueRow("Serial", drive.serial.ifBlank { "—" })
            KeyValueRow("Capacity", String.format(Locale.US, "%,d × %d B", drive.totalBlocks, drive.blockSize))
            KeyValueRow("Bus path", drive.deviceName.ifBlank { "—" })
            KeyValueRow("Interface", "#${drive.interfaceNumber} BOT · ${drive.maxPacketIn}/${drive.maxPacketOut} B")
            drive.diskGuid?.let { KeyValueRow("Disk GUID", it) }
        }

        DetailGroup("Partitions · ${drive.partitionScheme}") {
            if (drive.partitions.isEmpty()) {
                Muted("No partitions found.")
            } else {
                drive.partitions.forEach { p ->
                    KeyValueRow("${p.index}. ${p.name.ifBlank { "Partition" }}", "${p.typeLabel} · ${p.sizeLabel}", mono = false)
                }
            }
        }

        if (drive.smartAttributes.isNotEmpty()) {
            DetailGroup("SMART (SAT)") {
                drive.smartAttributes.forEach { a ->
                    KeyValueRow("${a.id} ${a.name}", "${a.value} / ${a.worst} / thr ${a.threshold}${if (a.warn) "  ⚠" else ""}")
                }
            }
        }

        DetailGroup(
            title = "Read speed by zone",
            trailing = {
                TextButton(
                    onClick = actions.onRunSpeedProbe,
                    enabled = !state.probeRunning && !state.isRunning,
                ) {
                    if (state.probeRunning) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Speed, null, Modifier.size(18.dp))
                    }
                    Text("Measure", Modifier.padding(start = Spacing.sm))
                }
            },
        ) {
            if (drive.flashZoneProfile.isEmpty()) {
                Muted("Reads 32 KB at six points across the drive to reveal slow or failing zones.")
            } else {
                SpeedBars(drive)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            OutlinedButton(
                onClick = { onDismiss(); actions.onOpenDevicePicker() },
                enabled = !state.isRunning,
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Rounded.SwapHoriz, null, Modifier.size(18.dp))
                Text("Switch", Modifier.padding(start = Spacing.sm), maxLines = 1)
            }
            FilledTonalButton(
                onClick = { onDismiss(); actions.onEject() },
                enabled = !state.isRunning,
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Rounded.Eject, null, Modifier.size(18.dp))
                Text("Eject", Modifier.padding(start = Spacing.sm), maxLines = 1)
            }
        }
    }
}

@Composable
private fun DetailGroup(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column {
        Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            trailing?.invoke()
        }
        content()
    }
}

@Composable
private fun SpeedBars(drive: UsbDriveInfo) {
    val max = drive.flashZoneProfile.maxOf { it.readMbSec }.coerceAtLeast(1.0)
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm), modifier = Modifier.padding(top = Spacing.xs)) {
        drive.flashZoneProfile.forEach { z ->
            val failed = z.errors > 0
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(z.zone, style = MonoStyle, modifier = Modifier.widthIn(min = 44.dp), maxLines = 1)
                Box(
                    Modifier
                        .weight(1f)
                        .height(10.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(5.dp)),
                ) {
                    if (!failed) {
                        Box(
                            Modifier
                                .fillMaxWidth((z.readMbSec / max).toFloat().coerceIn(0.02f, 1f))
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(5.dp)),
                        )
                    }
                }
                Spacer(Modifier.width(Spacing.sm))
                Text(
                    text = if (failed) "read error" else String.format(Locale.US, "%.1f MB/s", z.readMbSec),
                    style = MonoStyle,
                    color = if (failed) AppTheme.status.danger else MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    modifier = Modifier.widthIn(min = 92.dp),
                )
            }
        }
    }
}

@Composable
private fun Muted(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
