package com.voxyn.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val VoxynCyan    = Color(0xFF00E5FF)
val VoxynBg      = Color(0xFF07090D)
val VoxynSurface = Color(0xFF12151C)
val VoxynText    = Color(0xFFEAF6FA)

private val DarkColors = darkColorScheme(
    primary         = VoxynCyan,
    background      = VoxynBg,
    surface         = VoxynSurface,
    onBackground    = VoxynText,
    onSurface       = VoxynText,
)

@Composable
fun VoxynTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkColors, content = content)
}
