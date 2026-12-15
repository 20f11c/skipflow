package com.skipflow.app

import android.content.Context

/**
 * 用户可调设置。
 *
 * 这里只放**引擎级**的开关。动作类型（续播 / 广告跳过）和具体场景
 * （直播间 / 带货卡）的开关全部由规则包声明、在订阅详情里切换 ——
 * 引擎本来就按前台包名判定，想临时停某个 App 关它的订阅即可，
 * 不需要再维护一套全局总闸。
 */
object AppSettings {

    private const val PREFS = "sd_settings"

    private const val KEY_DARK = "dark_mode_override"
    private const val KEY_A11Y_MODE = "accessibility_mode"
    private const val KEY_PINNED_SOURCE = "pinned_source"

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // === 引擎总开关 ===

    /** 无障碍模式：整个自动化引擎是否运行。 */
    fun isA11yMode(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_A11Y_MODE, true)

    fun setA11yMode(ctx: Context, value: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_A11Y_MODE, value).apply()
    }

    // === 外观 ===

    /** 0 = 跟随系统（默认），1 = 强制亮色，2 = 强制暗色。 */
    fun darkModeOverride(ctx: Context): Int = prefs(ctx).getInt(KEY_DARK, 0)

    fun setDarkModeOverride(ctx: Context, value: Int) {
        prefs(ctx).edit().putInt(KEY_DARK, value.coerceIn(0, 2)).apply()
    }

    // === 订阅页置顶 ===

    /** 置顶到订阅页顶部主卡片的来源 id；null 时回退到第一个生效来源。 */
    fun pinnedSource(ctx: Context): String? =
        prefs(ctx).getString(KEY_PINNED_SOURCE, null)?.takeIf { it.isNotBlank() }

    fun setPinnedSource(ctx: Context, sourceId: String?) {
        prefs(ctx).edit().apply {
            if (sourceId == null) remove(KEY_PINNED_SOURCE) else putString(KEY_PINNED_SOURCE, sourceId)
        }.apply()
    }
}
