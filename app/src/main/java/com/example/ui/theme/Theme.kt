package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val SkyRootColorScheme = darkColorScheme(
    primary = CyanPulse,
    onPrimary = DarkInk,
    primaryContainer = SurfaceElevated,
    onPrimaryContainer = CyanPulse,
    secondary = LimeLocal,
    onSecondary = DarkInk,
    secondaryContainer = SurfaceElevated,
    onSecondaryContainer = LimeLocal,
    tertiary = CoralVision,
    onTertiary = DarkInk,
    background = ObsidianBg,
    onBackground = SlateText,
    surface = SurfaceDark,
    onSurface = SlateText,
    surfaceVariant = SurfaceElevated,
    onSurfaceVariant = MutedSlate,
    outline = SurfaceBorder,
    error = CoralVision,
    onError = DarkInk
)

@Composable
fun MyApplicationTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = SkyRootColorScheme,
        typography = Typography,
        content = content
    )
}
