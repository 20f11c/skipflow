package com.skipflow.app.rules

import android.content.Context

/**
 * 规则开关的运行时状态。
 *
 * 关键点：**状态在内存里，读取是零成本**，切换立刻生效 —— 不参与规则编译，
 * 也不进编译缓存。规则包只是声明「有哪些开关、默认值是什么」，
 * 真正的开关值永远以这里为准。
 *
 * 为什么要这样：编译结果有 60 秒缓存（[RuleEngine] 的 CACHE_TTL_MS），
 * 如果把开关过滤放在编译阶段，用户切换后最多要等一分钟才生效，
 * 看起来就像「开关点了没用」。放在匹配时实时判断，切换即生效。
 */
object RuleSwitchStore {

    private const val PREFS = "sd_rule_switches"

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 用户是否开启了这个开关；没存过时用规则包声明的默认值。 */
    fun isOn(ctx: Context, key: String, defaultOn: Boolean): Boolean =
        prefs(ctx).getBoolean(key, defaultOn)

    fun setOn(ctx: Context, key: String, on: Boolean) {
        prefs(ctx).edit().putBoolean(key, on).apply()
    }

    /** 某个订阅下所有开关的当前值：switchId → 是否开启。 */
    fun snapshot(ctx: Context, subId: String, switches: List<RuleSwitch>): Map<String, Boolean> {
        val p = prefs(ctx)
        return switches.associate { it.id to p.getBoolean(keyOf(subId, it.id), it.defaultOn) }
    }

    /** 开关 key 带上订阅 id：不同规则包可以有同名开关，互不干扰。 */
    fun keyOf(subId: String, switchId: String): String = "$subId/$switchId"
}
