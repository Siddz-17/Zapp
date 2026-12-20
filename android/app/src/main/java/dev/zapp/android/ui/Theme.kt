package dev.zapp.android.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object Z {
    val Bg = Color(0xFF0E0F12)
    val Panel = Color(0xFF16171B)
    val Line = Color(0xFF26282E)
    val Text = Color(0xFFF2F2EF)
    val Muted = Color(0xFF8B8D94)
    val Zap = Color(0xFFC6FF3D)
    val ZapInk = Color(0xFF1B2A00)
    val Paper = Color(0xFFFBF9F4)
    val PaperEdge = Color(0xFFE9E4D8)
    val Ink = Color(0xFF1B1C1F)
    val Danger = Color(0xFFFF6369)
}

@Composable
fun ZappTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Z.Zap, onPrimary = Z.ZapInk,
            secondary = Z.Zap, onSecondary = Z.ZapInk,
            background = Z.Bg, onBackground = Z.Text,
            surface = Z.Panel, onSurface = Z.Text,
            surfaceVariant = Z.Line, onSurfaceVariant = Z.Muted,
            surfaceContainer = Z.Panel, surfaceContainerHigh = Color(0xFF1C1D22), surfaceContainerLow = Z.Panel,
            outline = Z.Line, error = Z.Danger,
        ),
        typography = Typography(),
        content = content,
    )
}
