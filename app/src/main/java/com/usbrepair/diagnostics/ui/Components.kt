package com.usbrepair.diagnostics.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.usbrepair.diagnostics.ui.theme.LocalDiagnosticPalette
import com.usbrepair.diagnostics.ui.theme.MonoFont
import com.usbrepair.diagnostics.usb.DestructiveAction
import com.usbrepair.diagnostics.usb.FlashZonePoint
import com.usbrepair.diagnostics.usb.SectorState
import com.usbrepair.diagnostics.usb.UsbDriveInfo
import java.util.Locale

@Composable
fun SurfaceHealthRing(
    healthPercent: Int,
    hasErrors: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalDiagnosticPalette.current
    val ringColor = if (hasErrors) palette.slow else palette.ok
    val trackColor = palette.unscanned

    Box(modifier = modifier.size(50.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = 4.5.dp.toPx()
            val inset = stroke / 2f
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke),
            )
            drawArc(
                color = ringColor,
                startAngle = -90f,
                sweepAngle = (healthPercent.coerceIn(0, 100) / 100f) * 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        Text(
            text = "$healthPercent%",
            fontFamily = MonoFont,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = palette.textPrimary,
        )
    }
}

@Composable
fun MiniSpeedSparkline(
    data: List<Float>,
    modifier: Modifier = Modifier,
) {
    val palette = LocalDiagnosticPalette.current
    val strokeColor = palette.primary

    Canvas(modifier = modifier.fillMaxWidth().height(32.dp)) {
        if (data.isEmpty()) return@Canvas
        val minV = data.minOrNull() ?: 0f
        val maxV = data.maxOrNull() ?: 0f
        val span = maxV - minV
        val padY = 3.dp.toPx()
        val usableH = (size.height - padY * 2).coerceAtLeast(1f)
        val denomX = (data.size - 1).coerceAtLeast(1)

        val pts = data.mapIndexed { i, v ->
            val x = (i.toFloat() / denomX) * size.width
            val y = if (span < 0.01f) {
                if (maxV <= 0f) size.height - 2.dp.toPx() else size.height / 2f
            } else {
                padY + (1f - (v - minV) / span) * usableH
            }
            Offset(x, y)
        }

        val linePath = Path().apply {
            moveTo(pts.first().x, pts.first().y)
            for (i in 0 until pts.size - 1) {
                val p0 = pts[i]
                val p1 = pts[i + 1]
                val midX = (p0.x + p1.x) / 2f
                cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
            }
        }
        val areaPath = Path().apply {
            addPath(linePath)
            lineTo(pts.last().x, size.height)
            lineTo(pts.first().x, size.height)
            close()
        }

        drawPath(
            path = areaPath,
            brush = Brush.verticalGradient(
                colors = listOf(strokeColor.copy(alpha = 0.28f), strokeColor.copy(alpha = 0f)),
            ),
        )
        drawPath(
            path = linePath,
            color = strokeColor,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

@Composable
fun SectorGrid(
    sectors: List<SectorState>,
    totalBlocks: Long,
) {
    val palette = LocalDiagnosticPalette.current
    var selectedIdx by remember { mutableStateOf<Int?>(null) }
    val cols = 20
    val rows = (sectors.size + cols - 1) / cols
    val chunkSize = (totalBlocks / sectors.size.coerceAtLeast(1)).coerceAtLeast(1L)

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Sector Map",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
            )
            Text(
                text = String.format(Locale.US, "%d clusters · %.1fM LBAs", sectors.size, totalBlocks / 1_000_000.0),
                fontFamily = MonoFont,
                fontSize = 11.sp,
                color = palette.textMuted,
            )
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = palette.surfaceSubtle,
            border = BorderStroke(1.dp, palette.border),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                for (r in 0 until rows) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        for (c in 0 until cols) {
                            val idx = r * cols + c
                            if (idx < sectors.size) {
                                val state = sectors[idx]
                                val isSel = selectedIdx == idx
                                val color = when (state) {
                                    SectorState.OK -> palette.ok
                                    SectorState.SLOW -> palette.slow
                                    SectorState.BAD -> palette.bad
                                    SectorState.UNSCANNED -> palette.unscanned
                                }
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(12.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(color)
                                        .then(
                                            if (isSel) {
                                                Modifier.border(
                                                    1.5.dp,
                                                    palette.textPrimary,
                                                    RoundedCornerShape(3.dp),
                                                )
                                            } else {
                                                Modifier
                                            },
                                        )
                                        .clickable {
                                            selectedIdx = if (selectedIdx == idx) null else idx
                                        },
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LegendChip(palette.ok, "OK")
                LegendChip(palette.slow, "Slow")
                LegendChip(palette.bad, "Bad")
            }
            Text(
                text = "Tap block to inspect",
                fontSize = 11.sp,
                color = palette.textMuted,
            )
        }

        selectedIdx?.let { idx ->
            val state = sectors.getOrElse(idx) { SectorState.UNSCANNED }
            val startLba = idx * chunkSize
            val endLba = ((idx + 1) * chunkSize - 1L).coerceAtMost((totalBlocks - 1L).coerceAtLeast(0L))
            val label = when (state) {
                SectorState.OK -> "Healthy"
                SectorState.SLOW -> "Slow (>150ms)"
                SectorState.BAD -> "Bad LBA"
                SectorState.UNSCANNED -> "Unscanned"
            }
            val labelColor = when (state) {
                SectorState.OK -> palette.ok
                SectorState.SLOW -> palette.slow
                SectorState.BAD -> palette.bad
                SectorState.UNSCANNED -> palette.textMuted
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = palette.surfaceSubtle,
                border = BorderStroke(1.dp, palette.border),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = String.format(Locale.US, "LBA %,d..%,d", startLba, endLba),
                        fontFamily = MonoFont,
                        fontSize = 11.sp,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = label,
                        fontFamily = MonoFont,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = labelColor,
                    )
                }
            }
        }
    }
}

@Composable
private fun LegendChip(color: Color, label: String) {
    val palette = LocalDiagnosticPalette.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(modifier = Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(color))
        Text(text = label, fontSize = 11.sp, color = palette.textMuted)
    }
}

@Composable
fun FlashReadSpeedChart(
    profile: List<FlashZonePoint>,
    modifier: Modifier = Modifier,
) {
    val palette = LocalDiagnosticPalette.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = palette.surfaceSubtle,
        border = BorderStroke(1.dp, palette.border),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "LBA Zone Read Speed",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                )
                Text(
                    text = "MB/s · red = errors",
                    fontFamily = MonoFont,
                    fontSize = 10.sp,
                    color = palette.textMuted,
                )
            }
            Spacer(Modifier.height(10.dp))
            Canvas(modifier = Modifier.fillMaxWidth().height(124.dp)) {
                if (profile.isEmpty()) return@Canvas
                val maxSpeed = (profile.maxOfOrNull { it.readMbSec } ?: 10.0).coerceAtLeast(1.0) * 1.15
                val padX = 12.dp.toPx()
                val padY = 10.dp.toPx()
                val w = (size.width - padX * 2).coerceAtLeast(1f)
                val h = (size.height - padY * 2).coerceAtLeast(1f)

                // Horizontal guide lines
                for (i in 0..3) {
                    val y = padY + (h / 3f) * i
                    drawLine(
                        color = palette.border,
                        start = Offset(padX, y),
                        end = Offset(size.width - padX, y),
                        strokeWidth = 1.dp.toPx(),
                    )
                }

                val denom = (profile.size - 1).coerceAtLeast(1)
                val pts = profile.mapIndexed { idx, p ->
                    val x = padX + (idx.toFloat() / denom) * w
                    val y = padY + (1f - (p.readMbSec / maxSpeed).toFloat().coerceIn(0f, 1f)) * h
                    Offset(x, y)
                }

                val path = Path().apply {
                    moveTo(pts.first().x, pts.first().y)
                    for (i in 1 until pts.size) {
                        lineTo(pts[i].x, pts[i].y)
                    }
                }
                val fillPath = Path().apply {
                    addPath(path)
                    lineTo(pts.last().x, size.height - padY)
                    lineTo(pts.first().x, size.height - padY)
                    close()
                }
                drawPath(
                    fillPath,
                    brush = Brush.verticalGradient(
                        listOf(palette.primary.copy(alpha = 0.25f), palette.primary.copy(alpha = 0.02f)),
                    ),
                )
                drawPath(path, color = palette.primary, style = Stroke(width = 2.dp.toPx()))
                pts.forEachIndexed { i, pt ->
                    val hasErr = profile[i].errors > 0
                    drawCircle(
                        color = if (hasErr) palette.bad else palette.primary,
                        radius = if (hasErr) 5.dp.toPx() else 3.5.dp.toPx(),
                        center = pt,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                profile.forEach { pt ->
                    Text(
                        text = pt.zone,
                        fontFamily = MonoFont,
                        fontSize = 10.sp,
                        color = palette.textMuted,
                    )
                }
            }
        }
    }
}

@Composable
fun DestructiveConfirmDialog(
    action: DestructiveAction,
    drive: UsbDriveInfo,
    badSectorCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (DestructiveAction) -> Unit,
) {
    val palette = LocalDiagnosticPalette.current
    val isFormat = action == DestructiveAction.FORMAT

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = palette.surface,
            border = BorderStroke(1.dp, palette.border),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.destructive)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.Warning, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                    Text(
                        text = if (isFormat) "DESTRUCTIVE FORMAT" else "DESTRUCTIVE SECTOR REPAIR",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                    )
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = palette.destructiveSoftBg,
                    border = BorderStroke(1.dp, palette.destructive),
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(
                            text = "TARGET: ${drive.productName}",
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = palette.destructiveText,
                        )
                        Text(
                            text = "VID: ${drive.vendorIdHex}  PID: ${drive.productIdHex} · ${drive.capacityLabel}",
                            fontFamily = MonoFont,
                            fontSize = 11.sp,
                            color = palette.destructiveText,
                        )
                    }
                }

                Text(
                    text = if (isFormat) {
                        "All partitions and files on this USB drive will be permanently erased and overwritten with a clean MBR + FAT32 filesystem."
                    } else {
                        "Zero-filling $badSectorCount unreadable LBA cluster(s) permanently destroys data stored in those sectors to trigger firmware spare reallocation."
                    },
                    fontSize = 13.sp,
                    color = palette.textPrimary,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onConfirm(action) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.destructive,
                            contentColor = Color.White,
                        ),
                    ) {
                        Text(if (isFormat) "Format Drive" else "Overwrite Bad Sectors")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicePickerSheet(
    devices: List<AttachedDeviceItem>,
    activeDeviceId: Int?,
    onSelect: (AttachedDeviceItem) -> Unit,
    onDetach: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalDiagnosticPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Select OTG Mass Storage",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = palette.textMuted)
                }
            }

            if (devices.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.surfaceSubtle,
                    border = BorderStroke(1.dp, palette.border),
                ) {
                    Text(
                        text = "No USB devices detected on OTG bus. Connect a USB flash drive or enclosure via USB-C OTG adapter.",
                        fontSize = 12.sp,
                        color = palette.textMuted,
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                    )
                }
            } else {
                devices.forEach { item ->
                    val active = activeDeviceId == item.device.deviceId
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (active) palette.primarySoftBg else palette.surfaceSubtle,
                        border = BorderStroke(1.dp, if (active) palette.primary else palette.border),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(item) },
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (active) palette.primary else palette.unscanned),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Rounded.Storage,
                                    contentDescription = null,
                                    tint = if (active) Color.White else palette.textMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = item.subtitle,
                                    fontFamily = MonoFont,
                                    fontSize = 11.sp,
                                    color = palette.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (active) {
                                Text(
                                    text = "Active",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.primary,
                                )
                            }
                        }
                    }
                }
            }

            if (activeDeviceId != null) {
                OutlinedButton(
                    onClick = onDetach,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text("Release Active USB Device to OS")
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}
