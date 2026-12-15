package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LightColorScheme = lightColorScheme(
    primary = CobaltPrimary,
    onPrimary = Color.White,
    primaryContainer = CobaltContainer,
    onPrimaryContainer = OnCobaltContainer,
    secondary = SignalTeal,
    onSecondary = Color.White,
    secondaryContainer = SignalTealContainer,
    onSecondaryContainer = OnSignalTealContainer,
    tertiary = AmberSpool,
    onTertiary = Color.White,
    tertiaryContainer = AmberContainer,
    onTertiaryContainer = OnAmberContainer,
    error = CrimsonError,
    onError = Color.White,
    errorContainer = CrimsonContainer,
    onErrorContainer = OnCrimsonContainer,
    background = StudioCanvasLight,
    onBackground = InkMidnight,
    surface = StudioSurfaceLight,
    onSurface = InkMidnight,
    surfaceVariant = StudioSurfaceVariantLight,
    onSurfaceVariant = InkMuted,
    outline = StudioOutlineLight,
    outlineVariant = Color(0xFFE2E8F0)
)

private val DarkColorScheme = darkColorScheme(
    primary = CobaltPrimaryDark,
    onPrimary = InkMidnight,
    primaryContainer = CobaltContainerDark,
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = SignalTealDark,
    onSecondary = InkMidnight,
    secondaryContainer = SignalTealContainerDark,
    onSecondaryContainer = Color(0xFFCCFBF1),
    tertiary = Color(0xFFFBBF24),
    onTertiary = InkMidnight,
    tertiaryContainer = Color(0xFF78350F),
    onTertiaryContainer = Color(0xFFFEF3C7),
    error = Color(0xFFF87171),
    onError = InkMidnight,
    errorContainer = Color(0xFF7F1D1D),
    onErrorContainer = Color(0xFFFEE2E2),
    background = StudioCanvasDark,
    onBackground = Color(0xFFF8FAFC),
    surface = StudioSurfaceDark,
    onSurface = Color(0xFFF8FAFC),
    surfaceVariant = StudioSurfaceVariantDark,
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = StudioOutlineDark,
    outlineVariant = Color(0xFF1E293B)
)

val OmniPrintShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun OmniPrintTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = OmniPrintShapes,
        content = content
    )
}
