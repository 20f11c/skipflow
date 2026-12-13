package com.skipflow.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 主题入口。
 *
 * 只有一件事要定：跟随系统明暗。**不提供 App 内深浅色开关** —— 那会让状态栏、
 * 系统对话框和 App 自己的判断分叉（上一版就出现过「选了深色、状态栏图标还是黑的」）。
 * 想做深色看系统设置就够了。
 */
val LocalPalette = staticCompositionLocalOf { LightPalette }

@Composable
fun AppTheme(
    /** 仅预览与截图用；运行时永远跟随系统。 */
    dark: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val isDark = dark ?: isSystemInDarkTheme()
    val p = if (isDark) DarkPalette else LightPalette

    val scheme = if (isDark) {
        darkColorScheme(
            primary = p.tint,
            onPrimary = p.onTint,
            background = p.canvas,
            onBackground = p.ink,
            surface = p.card,
            onSurface = p.ink,
            surfaceVariant = p.sunken,
            onSurfaceVariant = p.inkSoft,
            outline = p.hairline,
            error = p.danger,
            onError = Color(0xFF1A1200),
        )
    } else {
        lightColorScheme(
            primary = p.tint,
            onPrimary = p.onTint,
            background = p.canvas,
            onBackground = p.ink,
            surface = p.card,
            onSurface = p.ink,
            surfaceVariant = p.sunken,
            onSurfaceVariant = p.inkSoft,
            outline = p.hairline,
            error = p.danger,
            onError = Color.White,
        )
    }

    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
