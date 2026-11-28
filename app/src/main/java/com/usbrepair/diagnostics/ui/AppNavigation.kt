package com.usbrepair.diagnostics.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Healing
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.usbrepair.diagnostics.usb.RunningMode

/** Top-level destinations. Each function owns one tab; [mode] links a tab to its operation. */
enum class AppTab(val label: String, val mode: RunningMode?) {
    SCAN("Scan", RunningMode.SCAN),
    REPAIR("Repair", RunningMode.REPAIR),
    FORMAT("Format", RunningMode.FORMAT),
    LOGS("Logs", null),
    ;

    val icon: ImageVector
        get() = when (this) {
            SCAN -> Icons.Rounded.Search
            REPAIR -> Icons.Rounded.Healing
            FORMAT -> Icons.Rounded.CleaningServices
            LOGS -> Icons.Rounded.Terminal
        }

    companion object {
        fun forMode(mode: RunningMode): AppTab? = entries.firstOrNull { it.mode == mode }
    }
}

/** Phone layout: bottom navigation. */
@Composable
fun AppBottomBar(current: AppTab, state: UsbRepairUiState, onSelect: (AppTab) -> Unit) {
    NavigationBar {
        AppTab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == current,
                onClick = { onSelect(tab) },
                icon = { TabIcon(tab, state) },
                label = { Text(tab.label) },
            )
        }
    }
}

/** Tablet / landscape layout: navigation rail. */
@Composable
fun AppNavRail(current: AppTab, state: UsbRepairUiState, onSelect: (AppTab) -> Unit, modifier: Modifier = Modifier) {
    NavigationRail(
        modifier = modifier.fillMaxHeight(),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        windowInsets = WindowInsets(0, 0, 0, 0),
    ) {
        Spacer(Modifier.weight(1f))
        AppTab.entries.forEach { tab ->
            NavigationRailItem(
                selected = tab == current,
                onClick = { onSelect(tab) },
                icon = { TabIcon(tab, state) },
                label = { Text(tab.label) },
            )
        }
        Spacer(Modifier.weight(1f))
    }
}

/** Dot badge on the tab whose operation is running; count badge on Repair when bad areas await repair. */
@Composable
private fun TabIcon(tab: AppTab, state: UsbRepairUiState) {
    val running = tab.mode != null && state.runningMode == tab.mode
    val toRepair = if (tab == AppTab.REPAIR && !state.isRunning && state.hasSurfaceData) state.errorCount else 0
    BadgedBox(
        badge = {
            when {
                running -> Badge(containerColor = MaterialTheme.colorScheme.primary)
                toRepair > 0 -> Badge { Text(toRepair.toString()) }
            }
        },
    ) {
        Icon(tab.icon, contentDescription = null)
    }
}
