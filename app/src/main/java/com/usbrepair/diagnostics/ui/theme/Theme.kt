package com.usbrepair.diagnostics.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

data class UsbDiagnosticPalette(
    val dark: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceSubtle: Color,
    val border: Color,
    val heroCardBg: Color,
    val heroCardBorder: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val primary: Color,
    val primarySoftBg: Color,
    val ok: Color,
    val slow: Color,
    val bad: Color,
    val destructive: Color,
    val destructiveSoftBg: Color,
    val destructiveBorder: Color,
    val destructiveText: Color,
    val unscanned: Color,
)

val LightDiagnosticPalette = UsbDiagnosticPalette(
    dark = false,
    background = Color(0xFFF2F4F8),
    surface = Color(0xFFFFFFFF),
    surfaceSubtle = Color(0xFFF8FAFC),
    border = Color(0xFFDDE3EE),
    heroCardBg = Color(0xFF0F172A),
    heroCardBorder = Color(0xFF0F172A),
    textPrimary = Color(0xFF0F172A),
    textMuted = Color(0xFF64748B),
    primary = Color(0xFF2563EB),
    primarySoftBg = Color(0xFFDBEAFE),
    ok = Color(0xFF059669),
    slow = Color(0xFFF59E0B),
    bad = Color(0xFFEF4444),
    destructive = Color(0xFFDC2626),
    destructiveSoftBg = Color(0xFFFEF2F2),
    destructiveBorder = Color(0xFFFECACA),
    destructiveText = Color(0xFFDC2626),
    unscanned = Color(0xFFE2E8F0),
)

val DarkDiagnosticPalette = UsbDiagnosticPalette(
    dark = true,
    background = Color(0xFF0B0E14),
    surface = Color(0xFF131822),
    surfaceSubtle = Color(0xFF0E131D),
    border = Color(0xFF242D3F),
    heroCardBg = Color(0xFF161E2E),
    heroCardBorder = Color(0xFF28354E),
    textPrimary = Color(0xFFF8FAFC),
    textMuted = Color(0xFF94A3B8),
    primary = Color(0xFF60A5FA),
    primarySoftBg = Color(0x333B82F6),
    ok = Color(0xFF10B981),
    slow = Color(0xFFF59E0B),
    bad = Color(0xFFEF4444),
    destructive = Color(0xFFDC2626),
    destructiveSoftBg = Color(0x80450A0A),
    destructiveBorder = Color(0xFF7F1D1D),
    destructiveText = Color(0xFFFCA5A5),
    unscanned = Color(0xFF1E2638),
)

val LocalDiagnosticPalette = staticCompositionLocalOf { LightDiagnosticPalette }

val MonoFont = FontFamily.Monospace

private val LightColors = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color.White,
    background = Color(0xFFF2F4F8),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    error = Color(0xFFDC2626),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF60A5FA),
    onPrimary = Color(0xFF0B0E14),
    background = Color(0xFF0B0E14),
    onBackground = Color(0xFFF8FAFC),
    surface = Color(0xFF131822),
    onSurface = Color(0xFFF8FAFC),
    error = Color(0xFFEF4444),
)

@Composable
fun UsbRepairTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) DarkDiagnosticPalette else LightDiagnosticPalette
    CompositionLocalProvider(LocalDiagnosticPalette provides palette) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = Typography(),
            content = content,
        )
    }
}
