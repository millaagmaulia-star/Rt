package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val TikLiveDarkColorScheme = darkColorScheme(
    primary = CyberNeonCyan,
    onPrimary = CyberBgDeep,
    primaryContainer = Color(0xFF003B46),
    onPrimaryContainer = CyberNeonCyan,
    secondary = CyberNeonMagenta,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF470B28),
    onSecondaryContainer = CyberNeonMagenta,
    tertiary = CyberNeonGreen,
    onTertiary = CyberBgDeep,
    background = CyberBgDeep,
    onBackground = CyberTextPrimary,
    surface = CyberBgSurface,
    onSurface = CyberTextPrimary,
    surfaceVariant = CyberBgCard,
    onSurfaceVariant = CyberTextMuted,
    outline = CyberBorderDim,
)

@Composable
fun TikLiveRspTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = TikLiveDarkColorScheme,
        typography = Typography,
        content = content,
    )
}
