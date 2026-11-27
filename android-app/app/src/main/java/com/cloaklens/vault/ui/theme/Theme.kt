package com.cloaklens.vault.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val ObsidianBg = Color(0xFF070A0D)
val ObsidianSurface = Color(0xFF10161D)
val ObsidianSurfaceElevated = Color(0xFF17202A)
val ObsidianBorder = Color(0xFF222E3A)
val EmeraldPrimary = Color(0xFF10B981)
val EmeraldBright = Color(0xFF34D399)
val EmeraldContainer = Color(0xFF063B2B)
val RoseAccent = Color(0xFFF43F5E)
val TextPrimary = Color(0xFFF1F5F9)
val TextSecondary = Color(0xFF94A3B8)

private val CloakColorScheme = darkColorScheme(
    primary = EmeraldPrimary,
    onPrimary = Color(0xFF031A12),
    primaryContainer = EmeraldContainer,
    onPrimaryContainer = EmeraldBright,
    secondary = EmeraldBright,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = ObsidianSurface,
    onSurface = TextPrimary,
    surfaceVariant = ObsidianSurfaceElevated,
    onSurfaceVariant = TextSecondary,
    outline = ObsidianBorder,
    error = RoseAccent
)

@Composable
fun CloakLensTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CloakColorScheme,
        content = content
    )
}
