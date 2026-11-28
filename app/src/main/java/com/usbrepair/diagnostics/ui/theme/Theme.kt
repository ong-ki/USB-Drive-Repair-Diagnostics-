package com.usbrepair.diagnostics.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Spacing scale: every gap and padding in the UI comes from these four steps. */
object Spacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 16.dp
    val lg = 24.dp
}

/** Semantic status colors used for pills, sector cells and log levels. */
@Immutable
data class StatusColors(
    val success: Color,
    val successContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val danger: Color,
    val dangerContainer: Color,
    val neutral: Color,
    val neutralContainer: Color,
)

private val LightStatus = StatusColors(
    success = Color(0xFF15803D),
    successContainer = Color(0xFFDCFCE7),
    warning = Color(0xFFB45309),
    warningContainer = Color(0xFFFEF3C7),
    danger = Color(0xFFB91C1C),
    dangerContainer = Color(0xFFFEE2E2),
    neutral = Color(0xFF64748B),
    neutralContainer = Color(0xFFE2E8F0),
)

private val DarkStatus = StatusColors(
    success = Color(0xFF4ADE80),
    successContainer = Color(0xFF14321F),
    warning = Color(0xFFFBBF24),
    warningContainer = Color(0xFF3A2A0C),
    danger = Color(0xFFF87171),
    dangerContainer = Color(0xFF3B1414),
    neutral = Color(0xFF94A3B8),
    neutralContainer = Color(0xFF263041),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF1D4ED8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBE4FF),
    onPrimaryContainer = Color(0xFF0B1F5C),
    secondary = Color(0xFF475569),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE2E8F0),
    onSecondaryContainer = Color(0xFF1E293B),
    tertiaryContainer = Color(0xFFFEF3C7),
    onTertiaryContainer = Color(0xFF78350F),
    background = Color(0xFFF4F6FA),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFF4F6FA),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE6EAF1),
    onSurfaceVariant = Color(0xFF5B6576),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF0F3F8),
    surfaceContainerHigh = Color(0xFFE9EDF4),
    surfaceContainerHighest = Color(0xFFE2E7EF),
    outline = Color(0xFFC3CAD6),
    outlineVariant = Color(0xFFDDE2EA),
    error = Color(0xFFB91C1C),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8AB4FF),
    onPrimary = Color(0xFF0A1A44),
    primaryContainer = Color(0xFF1E3A8A),
    onPrimaryContainer = Color(0xFFDBE4FF),
    secondary = Color(0xFFA7B2C4),
    onSecondary = Color(0xFF111827),
    secondaryContainer = Color(0xFF2A3445),
    onSecondaryContainer = Color(0xFFE2E8F0),
    tertiaryContainer = Color(0xFF3A2A0C),
    onTertiaryContainer = Color(0xFFFDE68A),
    background = Color(0xFF0E1117),
    onBackground = Color(0xFFE8ECF2),
    surface = Color(0xFF0E1117),
    onSurface = Color(0xFFE8ECF2),
    surfaceVariant = Color(0xFF222A36),
    onSurfaceVariant = Color(0xFF9AA5B6),
    surfaceContainerLowest = Color(0xFF0A0D12),
    surfaceContainerLow = Color(0xFF161B24),
    surfaceContainer = Color(0xFF1A202B),
    surfaceContainerHigh = Color(0xFF222936),
    surfaceContainerHighest = Color(0xFF2A3241),
    outline = Color(0xFF465166),
    outlineVariant = Color(0xFF2C3442),
    error = Color(0xFFF87171),
    onError = Color(0xFF3B0A0A),
    errorContainer = Color(0xFF5B1717),
    onErrorContainer = Color(0xFFFEE2E2),
)

val MonoFont: FontFamily = FontFamily.Monospace

private val AppTypography = Typography().let { base ->
    base.copy(
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
        titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
        labelSmall = base.labelSmall.copy(fontWeight = FontWeight.Medium, letterSpacing = 0.6.sp),
    )
}

/** Monospace style for LBAs, hex dumps and log lines. */
val MonoStyle = TextStyle(fontFamily = MonoFont, fontSize = 12.sp, lineHeight = 17.sp)

private val LocalStatusColors = staticCompositionLocalOf { LightStatus }

object AppTheme {
    val status: StatusColors
        @Composable @ReadOnlyComposable get() = LocalStatusColors.current
}

@Composable
fun UsbRepairTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalStatusColors provides if (darkTheme) DarkStatus else LightStatus) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = AppTypography,
            content = content,
        )
    }
}
