package com.openjarvis.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object VoidColor {
    val Void950 = Color(0xFF05060A)
    val Void900 = Color(0xFF0A0C14)
    val Void800 = Color(0xFF11141F)
    val Void700 = Color(0xFF1A1E2E)
    val Void600 = Color(0xFF242A3D)
    val Violet = Color(0xFF8B5CF6)
    val VioletDim = Color(0xFF5B3FA8)
    val Cyan = Color(0xFF22D3EE)
    val Green = Color(0xFF34D399)
    val Red = Color(0xFFF87171)
    val Amber = Color(0xFFFBBF24)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val TextDisabled = Color(0xFF64748B)
    val BorderSubtle = Color(0xFF2A3045)
    val BorderGlow = Color(0x668B5CF6)
}

private val VoidColorScheme = darkColorScheme(
    primary = VoidColor.Violet,
    secondary = VoidColor.Cyan,
    background = VoidColor.Void950,
    surface = VoidColor.Void900,
    error = VoidColor.Red,
    onPrimary = VoidColor.TextPrimary,
    onSecondary = VoidColor.Void950,
    onBackground = VoidColor.TextPrimary,
    onSurface = VoidColor.TextPrimary,
    onError = VoidColor.Void950
)

@Composable
fun OpenJarvisTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = VoidColorScheme, content = content)
}
