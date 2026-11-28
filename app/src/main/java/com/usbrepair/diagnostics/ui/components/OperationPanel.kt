package com.usbrepair.diagnostics.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.usbrepair.diagnostics.ui.AppTab
import com.usbrepair.diagnostics.ui.ConnectionPhase
import com.usbrepair.diagnostics.ui.UsbRepairActions
import com.usbrepair.diagnostics.ui.UsbRepairUiState
import com.usbrepair.diagnostics.ui.compactLba
import com.usbrepair.diagnostics.ui.connectionPhase
import com.usbrepair.diagnostics.ui.theme.AppTheme
import com.usbrepair.diagnostics.ui.theme.MonoFont
import com.usbrepair.diagnostics.ui.theme.Spacing
import com.usbrepair.diagnostics.ui.verb
import com.usbrepair.diagnostics.usb.RunningMode
import com.usbrepair.diagnostics.usb.SectorState
import java.util.Locale

/**
 * Skeleton shared by the Scan, Repair and Format tabs so all three read the same way:
 * options on top, a progress panel that takes the remaining height, and the main action
 * pinned at the bottom within thumb reach. Nothing scrolls on a normal phone.
 *
 * - Width ≥ 600 dp (tablet, landscape): options + action on the left, panel on the right.
 * - Very short windows (split screen): options and panel scroll, the action stays pinned.
 */
@Composable
fun FunctionLayout(
    title: String,
    controls: @Composable ColumnScope.() -> Unit,
    panel: @Composable (Modifier) -> Unit,
    action: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 600.dp
        val short = !wide && maxHeight < 440.dp
        when {
            wide -> Row(
                Modifier.widthIn(max = 1040.dp).fillMaxSize().padding(horizontal = Spacing.lg, vertical = Spacing.md),
                horizontalArrangement = Arrangement.spacedBy(Spacing.lg),
            ) {
                Column(Modifier.weight(0.9f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    Text(title, style = MaterialTheme.typography.titleLarge)
                    controls()
                    Spacer(Modifier.weight(1f))
                    action()
                }
                panel(Modifier.weight(1.1f).fillMaxHeight())
            }

            short -> Column(
                Modifier.fillMaxSize().padding(horizontal = Spacing.md, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    controls()
                    panel(Modifier.fillMaxWidth().height(340.dp))
                }
                action()
            }

            else -> Column(
                Modifier.fillMaxSize().padding(horizontal = Spacing.md, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                controls()
                panel(Modifier.weight(1f).fillMaxWidth())
                action()
            }
        }
    }
}

data class PanelStat(val label: String, val value: String, val emphasis: Tone? = null)

/**
 * Progress panel: title + percentage, progress bar, three stats, then the sector map
 * (or a [placeholder]) filling the rest, and the outcome message once finished.
 */
@Composable
fun OperationPanel(
    title: String,
    progress: Float,
    active: Boolean,
    stats: List<PanelStat>,
    cells: List<SectorState>,
    legend: List<Pair<Color, String>>,
    modifier: Modifier = Modifier,
    barColor: Color = MaterialTheme.colorScheme.primary,
    flash: Boolean = false,
    result: String? = null,
    placeholder: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val fraction = progress.coerceIn(0f, 1f)
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.fillMaxSize().padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${(fraction * 100).toInt()}%",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    fontFamily = MonoFont,
                    color = when {
                        active -> barColor
                        fraction >= 1f -> AppTheme.status.success
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            val animated by animateFloatAsState(fraction, label = "progress")
            val color by animateColorAsState(if (flash) AppTheme.status.danger else barColor, label = "barColor")
            LinearProgressIndicator(
                progress = { animated },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                color = color,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )

            StatRow {
                stats.forEach { st ->
                    StatCell(
                        label = st.label,
                        value = st.value,
                        modifier = Modifier.weight(1f),
                        valueColor = st.emphasis?.let { toneColors(it).first } ?: MaterialTheme.colorScheme.onSurface,
                        mono = true,
                    )
                }
            }

            if (placeholder != null) {
                Column(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                    content = placeholder,
                )
            } else {
                SectorMap(cells, Modifier.weight(1f).fillMaxWidth())
                LegendRow(legend, trailing = "${cells.count { it != SectorState.UNSCANNED }}/${cells.size}")
            }

            if (result != null) ResultMessage(result)
        }
    }
}

/** "LBA of 60.1M · 38.5M" while [mine]; a dash otherwise. */
fun positionStat(state: UsbRepairUiState, mine: Boolean): PanelStat =
    if (mine && state.totalScanBlocks > 0) {
        PanelStat("LBA of ${compactLba(state.totalScanBlocks)}", compactLba(state.currentLba))
    } else {
        PanelStat("LBA", "—")
    }

fun speedStat(state: UsbRepairUiState, mine: Boolean): PanelStat =
    PanelStat("MB/s", if (mine && state.speedMbSec > 0) String.format(Locale.US, "%.1f", state.speedMbSec) else "—")

@Composable
fun surfaceLegend(): List<Pair<Color, String>> = listOf(
    MaterialTheme.colorScheme.surfaceContainerHighest to "Unread",
    AppTheme.status.success to "OK",
    AppTheme.status.warning to "Slow",
    AppTheme.status.danger to "Bad",
)

/**
 * The bottom action slot. It always shows exactly one button, so the layout never shifts:
 * connect when there is no drive, stop while this tab's operation runs, a jump to the busy
 * tab while another operation runs, and otherwise the tab's own [primary] action.
 */
@Composable
fun TabActionArea(
    state: UsbRepairUiState,
    mode: RunningMode,
    actions: UsbRepairActions,
    onNavigate: (AppTab) -> Unit,
    stopLabel: String,
    primary: @Composable () -> Unit,
) {
    when {
        state.connectionPhase == ConnectionPhase.CONNECTING ->
            ActionButton("Connecting…", Icons.Rounded.HourglassTop, {}, enabled = false, style = ActionStyle.TONAL)

        state.connectionPhase == ConnectionPhase.EJECTED ->
            ActionButton("Reconnect drive", Icons.Rounded.Usb, actions.onReconnect, style = ActionStyle.TONAL)

        !state.isConnected ->
            ActionButton("Connect a drive", Icons.Rounded.Usb, actions.onOpenDevicePicker, style = ActionStyle.TONAL)

        state.runningMode == mode ->
            ActionButton(stopLabel, Icons.Rounded.Stop, actions.onStop, style = ActionStyle.DESTRUCTIVE)

        state.isRunning -> ActionButton(
            text = "${state.runningMode.verb()} in progress · View",
            icon = Icons.Rounded.HourglassTop,
            onClick = { AppTab.forMode(state.runningMode)?.let(onNavigate) },
            style = ActionStyle.OUTLINED,
        )

        else -> Box(Modifier.fillMaxWidth()) { primary() }
    }
}
