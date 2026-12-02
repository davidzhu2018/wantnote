package com.davidzhu.wantnote.desktop.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * 0.29.4：Windows 桌面端温润暖灰四段式视觉色板。
 */
object DesktopPalette {
    val WindowCanvas = Color(0xFFF2F0EC)
    val PanelSurface = Color(0xFFFFFFFF)
    val PanelBorder = Color(0xFFE6E2DA)
    val SidebarHover = Color(0xFFE8E5DF)
    val ItemSelected = Color(0xFFECE9E3)
    val SearchSurface = Color(0xFFF5F3EF)
    val TextPrimary = Color(0xFF24221F)
    val TextSecondary = Color(0xFF7B766E)
    val TextMuted = Color(0xFFA09A91)
    val TagAccent = Color(0xFFC86D3B)
    val TagChipBg = Color(0xFFF4F2EE)
    val BrandGreen = Color(0xFF53B875)
    val BrandBlue = Color(0xFF2B72FF)
    val Divider = Color(0xFFECE8E1)
    val TabActive = Color(0xFFFFFFFF)
    val TabInactive = Color(0xFFEAE7E1)
}

private val DesktopLightColorScheme = lightColorScheme(
    primary = DesktopPalette.BrandBlue,
    onPrimary = Color.White,
    background = DesktopPalette.WindowCanvas,
    onBackground = DesktopPalette.TextPrimary,
    surface = DesktopPalette.PanelSurface,
    onSurface = DesktopPalette.TextPrimary,
    surfaceVariant = DesktopPalette.SearchSurface,
    onSurfaceVariant = DesktopPalette.TextSecondary,
    outline = DesktopPalette.PanelBorder,
)

@Composable
fun WantNoteDesktopTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DesktopLightColorScheme,
        content = content,
    )
}
