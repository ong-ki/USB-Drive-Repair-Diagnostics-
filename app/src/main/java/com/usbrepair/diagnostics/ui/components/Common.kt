package com.usbrepair.diagnostics.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.usbrepair.diagnostics.ui.LogLevel
import com.usbrepair.diagnostics.ui.UsbRepairViewModel
import com.usbrepair.diagnostics.ui.theme.AppTheme
import com.usbrepair.diagnostics.ui.theme.MonoFont
import com.usbrepair.diagnostics.ui.theme.Spacing
import com.usbrepair.diagnostics.usb.SectorState

enum class Tone { SUCCESS, WARNING, DANGER, NEUTRAL, ACCENT }

/** (foreground, container) colors for a tone. */
@Composable
fun toneColors(tone: Tone): Pair<Color, Color> {
    val s = AppTheme.status
    val cs = MaterialTheme.colorScheme
    return when (tone) {
        Tone.SUCCESS -> s.success to s.successContainer
        Tone.WARNING -> s.warning to s.warningContainer
        Tone.DANGER -> s.danger to s.dangerContainer
        Tone.NEUTRAL -> s.neutral to s.neutralContainer
        Tone.ACCENT -> cs.primary to cs.primaryContainer
    }
}

@Composable
fun StatusPill(text: String, tone: Tone, modifier: Modifier = Modifier) {
    val (fg, bg) = toneColors(tone)
    Row(
        modifier = modifier
            .background(bg, RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).background(fg, CircleShape))
        Text(
            text = text,
            modifier = Modifier.padding(start = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            maxLines = 1,
        )
    }
}

/** Label-over-value cell used inside [StatRow]. */
@Composable
fun StatCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    mono: Boolean = false,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontFamily = if (mono) MonoFont else null,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Equal-width stat cells on an inset background. */
@Composable
fun StatRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        content = content,
    )
}

@Composable
fun KeyValueRow(key: String, value: String, mono: Boolean = true) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = key,
            modifier = Modifier.weight(0.42f).padding(end = Spacing.sm),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            modifier = Modifier.weight(0.58f),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = if (mono) MonoFont else null,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

private val MaxCell = 26.dp
private val CellGap = 3.dp

/**
 * Drive surface map, one cell per 1 % of the LBA range. It fills whatever space it is given:
 * the grid shape (10×10, 20×5, 25×4 or 50×2) is picked to make cells as large as possible,
 * so a tall phone gets a square map and a short landscape pane gets a wide strip.
 */
@Composable
fun SectorMap(cells: List<SectorState>, modifier: Modifier = Modifier) {
    val s = AppTheme.status
    val unscanned = MaterialTheme.colorScheme.surfaceContainerHighest
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val n = cells.size.coerceAtLeast(1)
        var columns = 20
        var cell = 0.dp
        for (c in listOf(10, 20, 25, 50).filter { n % it == 0 }.ifEmpty { listOf(n) }) {
            val rows = (n + c - 1) / c
            val byWidth = (maxWidth - CellGap * (c - 1)) / c
            val byHeight = if (constraints.hasBoundedHeight) (maxHeight - CellGap * (rows - 1)) / rows else byWidth
            val size = minOf(byWidth, byHeight, MaxCell)
            if (size > cell) {
                cell = size
                columns = c
            }
        }
        val rows = (n + columns - 1) / columns
        if (cell > 0.dp) {
            Canvas(
                Modifier.size(
                    width = cell * columns + CellGap * (columns - 1),
                    height = cell * rows + CellGap * (rows - 1),
                ),
            ) {
                val cellPx = cell.toPx()
                val gapPx = CellGap.toPx()
                val radius = CornerRadius(minOf(3.dp.toPx(), cellPx / 4f))
                cells.forEachIndexed { i, state ->
                    drawRoundRect(
                        color = when (state) {
                            SectorState.UNSCANNED -> unscanned
                            SectorState.OK -> s.success
                            SectorState.SLOW -> s.warning
                            SectorState.BAD -> s.danger
                        },
                        topLeft = Offset((i % columns) * (cellPx + gapPx), (i / columns) * (cellPx + gapPx)),
                        size = Size(cellPx, cellPx),
                        cornerRadius = radius,
                    )
                }
            }
        }
    }
}

@Composable
fun LegendRow(items: List<Pair<Color, String>>, trailing: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items.forEach { (color, label) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(color, RoundedCornerShape(2.dp)))
                Text(
                    text = label,
                    modifier = Modifier.padding(start = Spacing.xs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        if (trailing != null) {
            Text(
                text = trailing,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                maxLines = 1,
            )
        }
    }
}

/** Tinted message box: warnings above actions, and operation outcomes inside panels. */
@Composable
fun Callout(text: String, tone: Tone, icon: ImageVector, modifier: Modifier = Modifier, maxLines: Int = 4) {
    val (fg, bg) = toneColors(tone)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(bg, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
        Text(
            text = text,
            modifier = Modifier.padding(start = 10.dp),
            style = MaterialTheme.typography.bodySmall,
            color = fg,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Outcome message, colored by what it says (success, warning, error). */
@Composable
fun ResultMessage(text: String, modifier: Modifier = Modifier) {
    val (tone, icon) = when (UsbRepairViewModel.classifyLog(text)) {
        LogLevel.SUCCESS -> Tone.SUCCESS to Icons.Rounded.CheckCircle
        LogLevel.WARNING -> Tone.WARNING to Icons.Rounded.WarningAmber
        LogLevel.ERROR -> Tone.DANGER to Icons.Rounded.ErrorOutline
        LogLevel.INFO -> Tone.ACCENT to Icons.Rounded.Info
    }
    Callout(text, tone, icon, modifier, maxLines = 3)
}

enum class ActionStyle { PRIMARY, TONAL, DESTRUCTIVE, OUTLINED }

/** Full-width 52 dp button used for every tab's main action. */
@Composable
fun ActionButton(
    text: String,
    icon: ImageVector?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: ActionStyle = ActionStyle.PRIMARY,
) {
    val m = modifier.fillMaxWidth().height(52.dp)
    val shape = RoundedCornerShape(14.dp)
    val content: @Composable RowScope.() -> Unit = {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(Spacing.sm))
        }
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
    }
    when (style) {
        ActionStyle.PRIMARY -> Button(onClick = onClick, modifier = m, enabled = enabled, shape = shape, content = content)
        ActionStyle.TONAL -> FilledTonalButton(onClick = onClick, modifier = m, enabled = enabled, shape = shape, content = content)
        ActionStyle.OUTLINED -> OutlinedButton(onClick = onClick, modifier = m, enabled = enabled, shape = shape, content = content)
        ActionStyle.DESTRUCTIVE -> Button(
            onClick = onClick,
            modifier = m,
            enabled = enabled,
            shape = shape,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
            ),
            content = content,
        )
    }
}
