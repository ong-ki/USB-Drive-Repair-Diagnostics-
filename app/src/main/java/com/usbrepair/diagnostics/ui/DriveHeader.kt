package com.usbrepair.diagnostics.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Eject
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.UsbOff
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.usbrepair.diagnostics.ui.theme.AppTheme
import com.usbrepair.diagnostics.ui.theme.Spacing

/**
 * App bar that doubles as the connection status: phase icon, drive name, one line of essentials,
 * a context action (eject / connect / reconnect) and the overflow menu. While any operation runs,
 * its progress shows as a thin bar along the bottom edge, so it stays visible from every tab.
 */
@Composable
fun DriveHeader(
    state: UsbRepairUiState,
    actions: UsbRepairActions,
    onOpenDetails: () -> Unit,
    demoLabel: String? = null,
    onOpenDemoPicker: (() -> Unit)? = null,
    onExitDemo: () -> Unit = {},
) {
    val phase = state.connectionPhase
    val drive = state.activeDrive
    val status = AppTheme.status

    val title: String
    val subtitle: String
    val dot = when (phase) {
        ConnectionPhase.CONNECTED -> if (state.isRunning) MaterialTheme.colorScheme.primary else status.success
        ConnectionPhase.CONNECTING -> MaterialTheme.colorScheme.primary
        ConnectionPhase.EJECTED -> status.warning
        ConnectionPhase.FAILED -> status.danger
        ConnectionPhase.NO_DEVICE -> status.neutral
    }
    when (phase) {
        ConnectionPhase.CONNECTED -> {
            title = drive?.productName.orEmpty()
            // Most important first, so large font sizes only ever cut the least useful part.
            subtitle = buildList {
                if (state.isRunning) add("${state.runningMode.verb()} ${(state.progress * 100).toInt()}%")
                add(drive?.capacityLabel.orEmpty())
                if (!state.isRunning && state.hasSurfaceData) add("Health ${state.healthPercent}%")
                if (!state.isRunning) add(drive?.partitionScheme.orEmpty())
            }.joinToString(" · ")
        }
        ConnectionPhase.CONNECTING -> {
            title = "Connecting…"
            subtitle = "Reading drive identity"
        }
        // Short titles: these phases share the row with a Connect / Reconnect button.
        ConnectionPhase.EJECTED -> {
            title = "Drive ejected"
            subtitle = "Safe to unplug · ${state.ejectedDeviceName ?: "USB drive"}"
        }
        ConnectionPhase.FAILED -> {
            title = "Can't connect"
            subtitle = "Replug, then retry"
        }
        ConnectionPhase.NO_DEVICE -> {
            title = "No drive"
            subtitle = "Plug in via OTG"
        }
    }

    Surface(color = MaterialTheme.colorScheme.background) {
        Column(Modifier.statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(start = Spacing.sm, end = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(
                            enabled = phase == ConnectionPhase.CONNECTED,
                            onClickLabel = "Show drive details",
                            onClick = onOpenDetails,
                        )
                        .padding(Spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PhaseTile(phase)
                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(7.dp).background(dot, CircleShape))
                            Text(
                                text = subtitle,
                                modifier = Modifier.padding(start = 6.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (phase == ConnectionPhase.CONNECTED) {
                        Icon(
                            Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                when (phase) {
                    ConnectionPhase.CONNECTED -> IconButton(onClick = actions.onEject, enabled = !state.isRunning) {
                        Icon(Icons.Rounded.Eject, contentDescription = "Eject drive")
                    }
                    ConnectionPhase.EJECTED -> FilledTonalButton(
                        onClick = actions.onReconnect,
                        contentPadding = PaddingValues(horizontal = Spacing.md),
                    ) { Text("Reconnect") }
                    ConnectionPhase.NO_DEVICE, ConnectionPhase.FAILED -> FilledTonalButton(
                        onClick = actions.onOpenDevicePicker,
                        contentPadding = PaddingValues(horizontal = Spacing.md),
                    ) { Text("Connect") }
                    ConnectionPhase.CONNECTING -> Unit
                }
                OverflowMenu(state, actions, onOpenDetails, onOpenDemoPicker)
            }

            if (demoLabel != null) DemoStrip(demoLabel, onExit = onExitDemo)

            // Fixed 3 dp slot: divider when idle, live progress while running — no layout shift.
            Box(Modifier.fillMaxWidth().height(3.dp), contentAlignment = Alignment.BottomCenter) {
                if (state.isRunning) {
                    LinearProgressIndicator(
                        progress = { state.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxSize(),
                        trackColor = MaterialTheme.colorScheme.outlineVariant,
                        strokeCap = StrokeCap.Butt,
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                    )
                } else {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

@Composable
private fun PhaseTile(phase: ConnectionPhase) {
    val s = AppTheme.status
    val cs = MaterialTheme.colorScheme
    val (bg, fg) = when (phase) {
        ConnectionPhase.CONNECTED -> cs.primaryContainer to cs.onPrimaryContainer
        ConnectionPhase.CONNECTING -> cs.surfaceContainerHigh to cs.primary
        ConnectionPhase.EJECTED -> s.warningContainer to s.warning
        ConnectionPhase.FAILED -> s.dangerContainer to s.danger
        ConnectionPhase.NO_DEVICE -> cs.surfaceContainerHigh to cs.onSurfaceVariant
    }
    Box(Modifier.size(44.dp).background(bg, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
        if (phase == ConnectionPhase.CONNECTING) {
            CircularProgressIndicator(Modifier.size(22.dp), color = fg, strokeWidth = 2.5.dp)
        } else {
            Icon(
                imageVector = if (phase == ConnectionPhase.NO_DEVICE || phase == ConnectionPhase.FAILED) Icons.Rounded.UsbOff else Icons.Rounded.Usb,
                contentDescription = null,
                tint = fg,
            )
        }
    }
}

@Composable
private fun OverflowMenu(
    state: UsbRepairUiState,
    actions: UsbRepairActions,
    onOpenDetails: () -> Unit,
    onOpenDemoPicker: (() -> Unit)?,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Rounded.MoreVert, contentDescription = "More options")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Drive details") },
                leadingIcon = { Icon(Icons.Rounded.Info, null) },
                enabled = state.isConnected,
                onClick = { open = false; onOpenDetails() },
            )
            DropdownMenuItem(
                text = { Text("Switch drive") },
                leadingIcon = { Icon(Icons.Rounded.SwapHoriz, null) },
                enabled = !state.isRunning,
                onClick = { open = false; actions.onOpenDevicePicker() },
            )
            DropdownMenuItem(
                text = { Text("Rescan USB bus") },
                leadingIcon = { Icon(Icons.Rounded.Refresh, null) },
                onClick = { open = false; actions.onRefreshBus() },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Dark theme") },
                leadingIcon = { Icon(Icons.Rounded.DarkMode, null) },
                trailingIcon = if (state.darkMode) {
                    { Icon(Icons.Rounded.Check, contentDescription = "On") }
                } else {
                    null
                },
                onClick = { open = false; actions.onToggleTheme() },
            )
            DropdownMenuItem(
                text = { Text("Haptic feedback") },
                leadingIcon = { Icon(Icons.Rounded.Vibration, null) },
                trailingIcon = if (state.hapticsOn) {
                    { Icon(Icons.Rounded.Check, contentDescription = "On") }
                } else {
                    null
                },
                onClick = { open = false; actions.onToggleHaptics() },
            )
            if (onOpenDemoPicker != null) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("Preview with mock data…") },
                    leadingIcon = { Icon(Icons.Rounded.Science, null) },
                    onClick = { open = false; onOpenDemoPicker() },
                )
            }
        }
    }
}

@Composable
private fun DemoStrip(label: String, onExit: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.tertiaryContainer).padding(start = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Mock data · $label · actions off",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        TextButton(onClick = onExit) { Text("Exit") }
    }
}
