package com.vaulthealth.exporter.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val day = lightColorScheme(
    primary = Color(0xFF006B59), onPrimary = Color.White,
    background = Color(0xFFF1F5F3), surface = Color.White,
    onSurface = Color(0xFF102F31), onBackground = Color(0xFF102F31),
    surfaceVariant = Color(0xFFE1EBE7), onSurfaceVariant = Color(0xFF48615E),
    secondaryContainer = Color(0xFFB6F2D9), onSecondaryContainer = Color(0xFF073D39),
    outlineVariant = Color(0xFFDDE8E3),
)

private val night = darkColorScheme(
    primary = Color(0xFF96EBCA), onPrimary = Color(0xFF00392F),
    background = Color(0xFF091614), surface = Color(0xFF142724),
    onSurface = Color(0xFFE5F5F0), onBackground = Color(0xFFE5F5F0),
    surfaceVariant = Color(0xFF243C37), onSurfaceVariant = Color(0xFFB5CEC7),
    secondaryContainer = Color(0xFF22584A), onSecondaryContainer = Color(0xFFB6F2D9),
    outlineVariant = Color(0xFF314E47),
)

@Composable
fun VaultHealthTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) night else day) {
        Surface(color = MaterialTheme.colorScheme.background) { content() }
    }
}
