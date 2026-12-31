package com.home.umbra

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Corona = Color(0xFFF2B84B)

private val dark = darkColorScheme(
    primary = Corona, onPrimary = Color(0xFF2A1C00),
    primaryContainer = Color(0xFF3B2B0B), onPrimaryContainer = Color(0xFFFFDEA3),
    secondaryContainer = Color(0xFF2B2A2F), onSecondaryContainer = Color(0xFFE7E3DC),
    background = Color(0xFF0D0E12), onBackground = Color(0xFFEAE7E0),
    surface = Color(0xFF0D0E12), onSurface = Color(0xFFEAE7E0), onSurfaceVariant = Color(0xFFA9A6A0),
    surfaceContainerLow = Color(0xFF15161B), surfaceContainer = Color(0xFF191A20), surfaceContainerHigh = Color(0xFF212229),
    outline = Color(0xFF6E6C68), outlineVariant = Color(0xFF2E2F36),
    error = Color(0xFFFFB4A9), errorContainer = Color(0xFF5C1F17), onErrorContainer = Color(0xFFFFDAD4),
)

private val light = lightColorScheme(
    primary = Color(0xFF7D5700), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE2AE), onPrimaryContainer = Color(0xFF2A1C00),
    secondaryContainer = Color(0xFFE6E2D9), onSecondaryContainer = Color(0xFF26241F),
    background = Color(0xFFF5F3EE), onBackground = Color(0xFF1C1B19),
    surface = Color(0xFFF5F3EE), onSurface = Color(0xFF1C1B19), onSurfaceVariant = Color(0xFF5E5B55),
    surfaceContainerLow = Color(0xFFFFFFFF), surfaceContainer = Color(0xFFFBFAF7), surfaceContainerHigh = Color(0xFFECE9E2),
    outline = Color(0xFF8B8780), outlineVariant = Color(0xFFDAD6CD),
)

@Composable
fun UmbraTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light, content = content)
