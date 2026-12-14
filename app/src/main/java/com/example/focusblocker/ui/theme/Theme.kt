package com.example.focusblocker.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val FocusColorScheme = darkColorScheme(
    primary = Lavender,
    onPrimary = OnLavender,
    primaryContainer = LavenderDeep,
    onPrimaryContainer = TextPrimary,
    secondary = Mint,
    onSecondary = Midnight,
    tertiary = Coral,
    background = Midnight,
    onBackground = TextPrimary,
    surface = Midnight,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceDarkHigh,
    onSurfaceVariant = TextSecondary,
    surfaceContainer = SurfaceDark,
    surfaceContainerHigh = SurfaceDarkHigh,
    outline = OutlineDark,
    outlineVariant = OutlineDark,
)

/** Tema oscuro fijo: la app está pensada para un ambiente calmado y sin distracciones. */
@Composable
fun FocusBlockerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = FocusColorScheme,
        typography = Typography,
        content = content,
    )
}
