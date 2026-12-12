package com.dreamorigin.virtualprint.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF1F6F4A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCDEBD9),
    onPrimaryContainer = Color(0xFF07291A),
    secondaryContainer = Color(0xFFE2E9E4),
    onSecondaryContainer = Color(0xFF17201B),
    background = Color(0xFFF6F9F7),
    onBackground = Color(0xFF16201B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF16201B),
    surfaceVariant = Color(0xFFECF1EE),
    onSurfaceVariant = Color(0xFF4A5750),
    outline = Color(0xFF9AA8A1)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF6FD3A1),
    onPrimary = Color(0xFF00391F),
    primaryContainer = Color(0xFF14532F),
    onPrimaryContainer = Color(0xFFCDEBD9),
    secondaryContainer = Color(0xFF2A322D),
    onSecondaryContainer = Color(0xFFE2E9E4),
    background = Color(0xFF101412),
    onBackground = Color(0xFFE3E9E5),
    surface = Color(0xFF161B18),
    onSurface = Color(0xFFE3E9E5),
    surfaceVariant = Color(0xFF232A26),
    onSurfaceVariant = Color(0xFFB9C4BD),
    outline = Color(0xFF64716A)
)

@Composable
fun VirtualPrintTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
