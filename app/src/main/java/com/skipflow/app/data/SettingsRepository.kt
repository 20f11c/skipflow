package com.skipflow.app.data

import android.content.Context
import com.skipflow.app.AppSettings

/**
 * 设置与外观偏好的数据边界（UI 只通过这里读写，不直接碰 SharedPreferences）。
 *
 * 键名与取值约定保持与旧版本完全一致：`sd_settings`。
 */
object SettingsRepository {

    /** 无障碍模式：整个自动化引擎是否运行。 */
    fun isA11yMode(ctx: Context): Boolean = AppSettings.isA11yMode(ctx)

    fun setA11yMode(ctx: Context, value: Boolean) = AppSettings.setA11yMode(ctx, value)

    /** 0 = 跟随系统（默认），1 = 强制亮色，2 = 强制暗色。 */
    fun darkModeOverride(ctx: Context): Int = AppSettings.darkModeOverride(ctx)

    fun setDarkModeOverride(ctx: Context, value: Int) =
        AppSettings.setDarkModeOverride(ctx, value)

    /** 恢复默认设置：无障碍模式回到开启。其他设置不动（与旧实现一致）。 */
    fun resetDefaults(ctx: Context) = setA11yMode(ctx, true)
}
