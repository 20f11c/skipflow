package com.skipflow.app.rules

import android.content.Context

/**
 * 目标包名本地授权（Kimi优化方案 §3.1）。
 *
 * 远程规则包能声明「操作哪个包名」，但**不能自我授权**：是否允许读取并操作某个
 * 第三方 App 的界面，必须由用户在本机明确批准。授权记录只由本类写入，远程数据
 * 只是「请求」，无法绕过。
 *
 * 信任来源见 [isAllowed]：官方源（内置 id / 已验签）自动放行，未签名第三方源
 * 必须逐包授权。
 */
object TargetGrantStore {

    private const val PREFS = "sd_target_grants"
    private const val PREFIX = "grant:"

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun keyOf(subId: String, packageName: String): String = "$PREFIX$subId:$packageName"

    fun isGranted(ctx: Context, subId: String, packageName: String): Boolean =
        prefs(ctx).getBoolean(keyOf(subId, packageName), false)

    fun grant(ctx: Context, subId: String, packageName: String) {
        if (packageName.isBlank() || packageName == "*") return
        prefs(ctx).edit().putBoolean(keyOf(subId, packageName), true).apply()
    }

    fun revoke(ctx: Context, subId: String, packageName: String) {
        prefs(ctx).edit().remove(keyOf(subId, packageName)).apply()
    }

    /**
     * 判定某订阅对目标包名是否可用。
     * - 官方源 id（随 APK 内置、用户开箱即用）自动放行；
     * - 已验签官方源自动放行；
     * - 其余（未签名第三方源）必须已本地授权。
     *
     * 官方源自动放行是为了不破坏现有用户：内置规则随 APK 发布、远程官方规则
     * 经过验签，等价于用户已信任。第三方源则必须逐包授权。
     */
    fun isAllowed(
        ctx: Context,
        subId: String,
        packageName: String,
        trust: RuleTrust,
    ): Boolean {
        if (packageName.isBlank() || packageName == "*") return false
        if (subId in RuleStore.OFFICIAL_IDS) return true
        if (trust == RuleTrust.VERIFIED_OFFICIAL) return true
        return isGranted(ctx, subId, packageName)
    }
}
