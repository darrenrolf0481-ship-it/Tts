package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val PiperDarkColorScheme = darkColorScheme(
    primary = SignalVermilion,
    onPrimary = Color.White,
    primaryContainer = SignalVermilionDark,
    onPrimaryContainer = SignalVermilionSoft,
    secondary = OscilloscopeTeal,
    onSecondary = Color(0xFF04221F),
    secondaryContainer = OscilloscopeTealDark,
    onSecondaryContainer = OscilloscopeTealSoft,
    tertiary = VuAmber,
    onTertiary = Color(0xFF241803),
    tertiaryContainer = VuAmberDark,
    onTertiaryContainer = VuAmberSoft,
    background = ObsidianBg,
    onBackground = WarmIvory,
    surface = StudioSurface,
    onSurface = WarmIvory,
    surfaceVariant = StudioSurfaceElevated,
    onSurfaceVariant = MutedSlate,
    surfaceContainerLowest = ObsidianBg,
    surfaceContainerLow = StudioSurface,
    surfaceContainer = StudioSurfaceElevated,
    surfaceContainerHigh = StudioSurfaceHighest,
    outline = StudioOutline,
    outlineVariant = StudioOutlineSubtle,
    error = ErrorCoral,
    onError = Color(0xFF2C0609),
    errorContainer = ErrorContainerDark,
    onErrorContainer = Color(0xFFFFD6D6)
)

private val PiperLightColorScheme = lightColorScheme(
    primary = VermilionLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDDD5),
    onPrimaryContainer = Color(0xFF410E05),
    secondary = TealLight,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCBF5EF),
    onSecondaryContainer = Color(0xFF052E2A),
    tertiary = Color(0xFFB56C0B),
    onTertiary = Color.White,
    background = ParchmentBg,
    onBackground = InkCharcoal,
    surface = LightSurface,
    onSurface = InkCharcoal,
    surfaceVariant = LightSurfaceElevated,
    onSurfaceVariant = InkMuted,
    outline = LightOutline
)

private val PiperShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun PiperTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) PiperDarkColorScheme else PiperLightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = PiperTypography,
        shapes = PiperShapes,
        content = content
    )
}
