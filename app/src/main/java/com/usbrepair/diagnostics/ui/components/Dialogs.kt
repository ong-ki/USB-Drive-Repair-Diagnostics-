package com.usbrepair.diagnostics.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.usbrepair.diagnostics.ui.AttachedDeviceItem
import com.usbrepair.diagnostics.ui.theme.MonoFont
import com.usbrepair.diagnostics.ui.theme.Spacing
import com.usbrepair.diagnostics.usb.DestructiveAction
import com.usbrepair.diagnostics.usb.UsbDriveInfo
import java.util.Locale

@Composable
fun DestructiveConfirmDialog(
    action: DestructiveAction,
    drive: UsbDriveInfo,
    badSectorCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (DestructiveAction) -> Unit,
) {
    val isFormat = action == DestructiveAction.FORMAT
    var acknowledged by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.WarningAmber, null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(if (isFormat) "Format drive as FAT32?" else "Overwrite bad sectors?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                TargetBox(drive)
                Text(
                    text = if (isFormat) {
                        "Every partition and file on this drive will be permanently erased and replaced with a new MBR + FAT32 volume."
                    } else {
                        "${com.usbrepair.diagnostics.ui.plural(badSectorCount, "bad area")} will be zero-filled so the controller can remap them. Any data in those sectors is lost."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(
                    Modifier.fillMaxWidth().clickable { acknowledged = !acknowledged },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = acknowledged, onCheckedChange = { acknowledged = it })
                    Text("I understand this cannot be undone", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = {
            Button(
                onClick = { onConfirm(action) },
                enabled = acknowledged,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) { Text(if (isFormat) "Format" else "Overwrite") }
        },
    )
}

@Composable
fun FullScanConfirmDialog(drive: UsbDriveInfo, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Start full scan?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                Text(
                    "A full scan reads every sector. Expect 10–30 minutes depending on size and speed. It does not modify data.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                TargetBox(drive)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = { Button(onClick = onConfirm) { Text("Start scan") } },
    )
}

@Composable
private fun TargetBox(drive: UsbDriveInfo) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(12.dp))
            .padding(12.dp),
    ) {
        Text(drive.productName, style = MaterialTheme.typography.titleSmall)
        Text(
            String.format(Locale.US, "%s · %s:%s · %,d LBAs", drive.capacityLabel, drive.vendorIdHex, drive.productIdHex, drive.totalBlocks),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = MonoFont,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicePickerSheet(
    devices: List<AttachedDeviceItem>,
    activeDeviceId: Int?,
    onSelect: (AttachedDeviceItem) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.md).padding(bottom = Spacing.lg).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Text("USB devices on the OTG bus", style = MaterialTheme.typography.titleMedium)
            Text(
                "Only USB Mass Storage (class 8, Bulk-Only) devices can be diagnosed.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (devices.isEmpty()) {
                Text(
                    "Nothing attached. Plug a drive in through an OTG adapter.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = Spacing.lg),
                )
            }
            devices.forEach { item ->
                val active = item.device.deviceId == activeDeviceId
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            RoundedCornerShape(12.dp),
                        )
                        .clickable(enabled = item.isMassStorage) { onSelect(item) }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Usb, null, tint = if (item.isMassStorage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column(Modifier.weight(1f).padding(start = Spacing.sm)) {
                        Text(item.title, style = MaterialTheme.typography.titleSmall)
                        Text(item.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    when {
                        active -> StatusPill("Active", Tone.SUCCESS)
                        !item.hasPermission && item.isMassStorage -> StatusPill("Authorize", Tone.WARNING)
                        item.isMassStorage -> Icon(Icons.Rounded.ChevronRight, null)
                    }
                }
            }
        }
    }
}
