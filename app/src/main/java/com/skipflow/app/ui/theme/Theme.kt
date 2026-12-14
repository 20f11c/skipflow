package com.skipflow.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.skipflow.app.data.SettingsRepository

/**
 * 外观模式。
 *
 * 用枚举而不是 Boolean：Boolean 表达不了「跟随系统」这一态
 * （见设计提案《主题与视觉规范》第 1 节）。持久化仍用 AppSettings 的 Int，
 * 保持与旧版本兼容，避免迁移。
 */
enum class ThemeMode { SYSTEM, DARK, LIGHT }

/** 默认跟随系统：用户没表态时，尊重系统设置比自己替他决定更合理。 */
fun currentThemeMode(ctx: android.content.Context): ThemeMode =
    when (SettingsRepository.darkModeOverride(ctx)) {
        1 -> ThemeMode.LIGHT
        2 -> ThemeMode.DARK
        else -> ThemeMode.SYSTEM
    }

/**
 * 把模式写回设置。
 *
 * **不能用 `mode.ordinal`**：枚举顺序是 SYSTEM=0/DARK=1/LIGHT=2，
 * 而 AppSettings 的约定是 0=系统/1=亮/2=暗 —— 后两位正好相反，
 * 直接用 ordinal 会导致「选深色变浅色」。这里显式映射。
 */
fun saveThemeMode(ctx: android.content.Context, mode: ThemeMode) {
    SettingsRepository.setDarkModeOverride(
        ctx,
        when (mode) {
            ThemeMode.SYSTEM -> 0
            ThemeMode.LIGHT -> 1
            ThemeMode.DARK -> 2
        },
    )
}

val LocalPalette = staticCompositionLocalOf { LightPalette }

/**
 * 主题入口。
 *
 * 支持三态：跟随系统 / 强制深色 / 强制浅色。
 * 主题变化只影响 Compose 重组，**不触碰无障碍服务** —— 提案第 8 节明确要求。
 *
 * @param dark 仅预览与截图用；运行时传 null 走 themeMode 判断。
 */
@Composable
fun AppTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dark: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val isDark = dark ?: when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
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
